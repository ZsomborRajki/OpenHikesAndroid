package app.openhikes

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class PhotoJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Inject
    lateinit var hikeRepository: HikeRepository

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun detailChipsClearTheExpandedSheetAndMoveIntoThePanelOnRotation() {
        ActivityScenario.launch<MainActivity>(seededPhotosIntent(photoCount = 2)).use { scenario ->
            openSeededHike()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_CAMERA_BUTTON))
            val camera = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_CAMERA_BUTTON).getUnclippedBoundsInRoot()
            val modes = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON).getUnclippedBoundsInRoot()
            assertThat(camera.bottom).isAtMost(modes.top)
            composeRule.onNodeWithTag(OpenHikesTestTags.SHEET_DRAG_HANDLE).performClick()
            val expanded = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).getUnclippedBoundsInRoot()
            assertThat(camera.bottom).isAtMost(expanded.top)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SUBTITLE).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ADD_PLACE_BUTTON).performScrollTo().assertIsDisplayed()

            RuntimeEnvironment.setQualifiers("w800dp-h400dp-land")
            scenario.recreate()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SIDE_PANEL))
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_CAMERA_BUTTON))
            val panel = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SIDE_PANEL).getUnclippedBoundsInRoot()
            val title = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_TITLE).getUnclippedBoundsInRoot()
            val docked = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_CAMERA_BUTTON).getUnclippedBoundsInRoot()
            assertThat(docked.top).isAtLeast(title.bottom)
            assertThat(docked.left).isAtLeast(panel.left)
            assertThat(docked.right).isAtMost(panel.right)
        }
    }

    @Test
    fun floatingPhotoControlsAndPinsFollowHikeDetailAcrossHistoryTabAndWithdrawAtRoot() {
        ActivityScenario.launch<MainActivity>(seededPhotosIntent(photoCount = 2)).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer

            // Library root never exposes floating camera or library buttons.
            composeRule.waitUntilAtLeastOneExists(
                hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_CAMERA_BUTTON).assertDoesNotExist()
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_PHOTO_LIBRARY_BUTTON).assertDoesNotExist()

            openSeededHike()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_CAMERA_BUTTON))
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_PHOTO_LIBRARY_BUTTON).assertIsDisplayed()
            composeRule.waitUntilMainLooperShows {
                renderer.lastTrailPhotosOverlay.value?.pins?.size == 2
            }
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).performScrollToKey("photos")
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_PHOTO_STRIP))
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).performScrollToKey("actions")
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SHARE_MENU_BUTTON).assertIsDisplayed()

            // Switching to History keeps map photo pins visible.
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).performScrollToKey("segment_tabs")
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SEGMENT_HISTORY).performClick()
            composeRule.waitForIdle()
            assertThat(renderer.lastTrailPhotosOverlay.value?.pins).hasSize(2)

            // Returning to library root withdraws floating controls and clears map photo pins.
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_BACK).performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.MAP_CAMERA_BUTTON))
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_PHOTO_LIBRARY_BUTTON).assertDoesNotExist()
            composeRule.waitUntilMainLooperShows {
                renderer.lastTrailPhotosOverlay.value?.pins.isNullOrEmpty()
            }
        }
    }

    @Test
    fun showOnMapClosesTheViewerOntoTheHikeWithThePhotosPinOpenAndDeletingEveryPhotoClosesIt() {
        ActivityScenario.launch<MainActivity>(seededPhotosIntent(photoCount = 2)).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            openSeededHike()

            composeRule.waitUntilMainLooperShows {
                renderer.lastTrailPhotosOverlay.value?.pins?.size == 2
            }
            val firstPin = requireNotNull(renderer.lastTrailPhotosOverlay.value?.pins?.first())
            val firstPhotoId = firstPin.pin.photo.id

            openPhotoInViewer(firstPhotoId)
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.PHOTO_SHARE_BUTTON),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DELETE_BUTTON).assertIsDisplayed()

            // Show on Map closes onto the hike, frames the photo's spot and opens its pin there.
            composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_SHOW_ON_MAP_BUTTON).performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.PHOTO_VIEWER), JOURNEY_WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).assertExists()
            composeRule.waitUntilMainLooperShows {
                renderer.lastTrailPhotosOverlay.value?.selectedPinId == firstPin.id &&
                    renderer.handledCommands.value.lastOrNull() is MapCameraCommand.FitBounds
            }

            // Deleting both photos from the viewer closes it onto a hike without photos.
            openPhotoInViewer(firstPhotoId)
            deleteCurrentPhotoInViewer()
            composeRule.waitUntilExactlyOneExists(hasText("1 of 1"), JOURNEY_WAIT_MILLIS)
            deleteCurrentPhotoInViewer()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN))
            composeRule.waitUntilDoesNotExist(
                hasTestTag(OpenHikesTestTags.HIKE_PHOTO_STRIP),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.waitUntilMainLooperShows {
                renderer.lastTrailPhotosOverlay.value?.pins.isNullOrEmpty()
            }
        }
    }

    @Test
    fun theViewerKeepsItsPhotoThroughARotationAndBackClosesItOntoTheSidePanel() {
        ActivityScenario.launch<MainActivity>(seededPhotosIntent(photoCount = 2)).use { scenario ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            openSeededHike()
            composeRule.waitUntilMainLooperShows {
                renderer.lastTrailPhotosOverlay.value?.pins?.size == 2
            }
            val secondPhotoId = requireNotNull(renderer.lastTrailPhotosOverlay.value?.pins?.get(1)?.pin?.photo?.id)
            assertThat(renderer.isMapCovered()).isFalse()

            openPhotoInViewer(secondPhotoId)
            composeRule.waitUntilExactlyOneExists(hasText("2 of 2"), JOURNEY_WAIT_MILLIS)
            // The map under it stays composed, and is told that nobody sees it.
            assertThat(renderer.isMapCovered()).isTrue()

            // Turned to a landscape phone, the same photo still covers the whole window.
            RuntimeEnvironment.setQualifiers("w800dp-h400dp-land")
            scenario.recreate()
            composeRule.waitUntilExactlyOneExists(hasText("2 of 2"), JOURNEY_WAIT_MILLIS)
            val rootWidth = composeRule.onNodeWithTag(OpenHikesTestTags.APP_ROOT).getUnclippedBoundsInRoot().right
            assertThat(composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_VIEWER).getUnclippedBoundsInRoot().right)
                .isEqualTo(rootWidth)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SIDE_PANEL).assertDoesNotExist()

            // Back closes it onto the hike, in the side panel beside the map.
            Espresso.pressBack()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.PHOTO_VIEWER), JOURNEY_WAIT_MILLIS)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN))
            assertThat(renderer.isMapCovered()).isFalse()
            val panelEdge = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SIDE_PANEL)
                .getUnclippedBoundsInRoot().right.value
            assertThat(panelEdge).isLessThan(rootWidth.value * 0.55f)
        }
    }

    @Test
    fun showOnMapAfterProcessDeathWithThePhotoOnTopFramesThePhotoRatherThanTheHike() {
        val intent = seededPhotosIntent(photoCount = 2)
        val renderer = trailMapRenderer as FakeTrailMapRenderer
        val first = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
        openSeededHike()
        composeRule.waitUntilMainLooperShows {
            renderer.lastTrailPhotosOverlay.value?.pins?.size == 2
        }
        val pin = requireNotNull(renderer.lastTrailPhotosOverlay.value?.pins?.get(1)).pin
        openPhotoInViewer(pin.photo.id)

        // The process dies with the photo on top: the hike beneath it has no ViewModel until the
        // photo closes.
        val saved = Bundle()
        first.pause().stop().saveInstanceState(saved).destroy()
        Robolectric.buildActivity(MainActivity::class.java, intent).setup(saved).use { _ ->
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.PHOTO_SHOW_ON_MAP_BUTTON),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            val handledBefore = renderer.handledCommands.value.size

            composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_SHOW_ON_MAP_BUTTON).performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.PHOTO_VIEWER), JOURNEY_WAIT_MILLIS)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN))
            // The hike opens on its photos' pins, which come after its first framing would have.
            composeRule.waitUntilMainLooperShows {
                renderer.lastTrailPhotosOverlay.value?.pins?.size == 2
            }

            val framings = renderer.handledCommands.value.drop(handledBefore)
                .filterIsInstance<MapCameraCommand.FitBounds>()
            assertThat(framings.map { it.bounds })
                .containsExactly(TrailPhotosOverlayState.photoSpotBounds(pin.coordinate))
        }
    }

    @Test
    fun omittedLocalPhotoFileShowsUnavailableStateAndHidesShareButton() {
        val intent = seededPhotosIntent(photoCount = 1).apply {
            putExtra(LaunchConfigReader.EXTRA_OMIT_SEEDED_PHOTO_FILES, "true")
        }
        ActivityScenario.launch<MainActivity>(intent).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            openSeededHike()

            composeRule.waitUntilMainLooperShows {
                renderer.lastTrailPhotosOverlay.value?.pins?.size == 1
            }
            val photo = requireNotNull(renderer.lastTrailPhotosOverlay.value?.pins?.single()?.pin?.photo)
            // The launch adds the photo first and takes its file away after; the viewer looks for it once.
            composeRule.waitUntilMainLooperShows { !runBlocking { hikeRepository.hasPhotoFile(photo) } }

            clickPhotoTile(photo.id)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PHOTO_VIEWER))
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.PHOTO_NOT_ON_THIS_DEVICE),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_SHARE_BUTTON).assertDoesNotExist()
            composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DELETE_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PHOTO_DELETE_DIALOG))
        }
    }

    @Test
    fun landscapeShowOnMapClosesBesideTheMapAndSettingsShowsPhotosStorage() {
        RuntimeEnvironment.setQualifiers("w800dp-h400dp-land")
        ActivityScenario.launch<MainActivity>(seededPhotosIntent(photoCount = 1)).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            openSeededHike()

            composeRule.waitUntilMainLooperShows {
                renderer.lastTrailPhotosOverlay.value?.pins?.size == 1
            }
            val photoId = requireNotNull(renderer.lastTrailPhotosOverlay.value?.pins?.single()?.pin?.photo?.id)

            openPhotoInViewer(photoId)
            val rootWidth = composeRule.onNodeWithTag(OpenHikesTestTags.APP_ROOT).getUnclippedBoundsInRoot().right.value
            val viewerWidth = composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_VIEWER)
                .getUnclippedBoundsInRoot().right.value
            assertThat(viewerWidth).isGreaterThan(rootWidth * 0.9f)

            // Show on Map closes onto the hike in the side panel beside the live map.
            composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_SHOW_ON_MAP_BUTTON).performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.PHOTO_VIEWER), JOURNEY_WAIT_MILLIS)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN))
            val panelEdge = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SIDE_PANEL)
                .getUnclippedBoundsInRoot().right.value
            assertThat(panelEdge).isLessThan(rootWidth * 0.55f)

            // Navigate back to library and verify Settings photo storage row & toggle.
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_BACK).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_BUTTON))
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_SCREEN))
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_STORAGE).performScrollTo().performClick()
            composeRule.onNodeWithTag(
                OpenHikesTestTags.SETTINGS_PHOTOS_STORAGE_ROW
            ).performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BACK).performClick()
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_HEALTH_PHOTOS).performScrollTo().performClick()
            composeRule.onNodeWithTag(OpenHikesTestTags.SAVE_PHOTOS_TO_LIBRARY_TOGGLE).performScrollTo().performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.SAVE_PHOTOS_TO_LIBRARY_TOGGLE) and isOn(),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.SAVE_PHOTOS_TO_LIBRARY_TOGGLE).assertIsOn()
        }
    }

    @Test
    fun placeDetailShowsPhotoButtonsAndRemoveDialogExplainsPhotosStayInGallery() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val intent = Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_PLACES_NAME)
        }
        ActivityScenario.launch<MainActivity>(intent).use { _ ->
            composeRule.waitUntilAtLeastOneExists(
                hasText(TestFixtures.THUMSEE_LOOP_PLACES_TITLE),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithText(TestFixtures.THUMSEE_LOOP_PLACES_TITLE).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN))
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).performScrollToKey("places")
            composeRule.onNodeWithText("Boathouse").performClick()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_PLACE_SCREEN))
            // The screen opens before the hike is read; its body comes a moment later.
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_PLACE_CAMERA),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_CAMERA).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_LIBRARY).assertIsDisplayed()

            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_PLACE_REMOVE).performScrollTo().performClick()
            composeRule.waitUntilAtLeastOneExists(hasText("Its photos stay in this hike’s gallery.", substring = true))
        }
    }

    private fun openSeededHike() {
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

    /** Taps the photo in the hike's strip, which can show it a moment after the map shows its pin. */
    private fun clickPhotoTile(photoId: String) {
        val tile = OpenHikesTestTags.hikePhotoTile(photoId)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).performScrollToKey("photos")
        composeRule.waitUntilExactlyOneExists(hasTestTag(tile), JOURNEY_WAIT_MILLIS)
        composeRule.onNodeWithTag(tile).performClick()
    }

    private fun openPhotoInViewer(photoId: String) {
        clickPhotoTile(photoId)
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PHOTO_VIEWER))
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.PHOTO_SHOW_ON_MAP_BUTTON),
            timeoutMillis = JOURNEY_WAIT_MILLIS
        )
    }

    private fun deleteCurrentPhotoInViewer() {
        // The new count may arrive before the first deletion has finished. The viewer keeps
        // Delete disabled until it can accept another request.
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.PHOTO_DELETE_BUTTON) and isEnabled(),
            timeoutMillis = JOURNEY_WAIT_MILLIS
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DELETE_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PHOTO_DELETE_DIALOG))
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DELETE_CONFIRM).performClick()
    }

    private fun seededPhotosIntent(photoCount: Int): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
            putExtra(LaunchConfigReader.EXTRA_SEED_PHOTO_COUNT, photoCount.toString())
        }
    }
}
