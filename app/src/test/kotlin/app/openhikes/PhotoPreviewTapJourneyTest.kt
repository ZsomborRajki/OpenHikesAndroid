package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.GeoCoordinate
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
import org.robolectric.annotation.Config

/** A photo's preview over the map gets out of the hiker's way with a tap, and takes only that tap. */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class PhotoPreviewTapJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    private val renderer: FakeTrailMapRenderer
        get() = trailMapRenderer as FakeTrailMapRenderer

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun aTapOnBareMapClosesAPhotosPreviewAndTheNextTapOpensTheTrailUnderIt() {
        ActivityScenario.launch<MainActivity>(photoHikeBesideOtherTrailsIntent()).use { _ ->
            openPhotoHike()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PHOTO_PIN), JOURNEY_WAIT_MILLIS)
            composeRule.runOnIdle { renderer.simulateCameraMove(MapCameraState(center = ON_GOTZENALM, zoom = 14.0)) }

            tapPin()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PHOTO_PIN_PREVIEW), JOURNEY_WAIT_MILLIS)

            composeRule.runOnIdle { renderer.simulateMapTap(BARE_MAP) }
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.PHOTO_PIN_PREVIEW), JOURNEY_WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_PIN).assertExists()

            composeRule.runOnIdle { renderer.simulateMapTap(ON_GOTZENALM) }
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_DETAIL_TITLE) and hasText("Gotzenalm"),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
        }
    }

    @Test
    fun aSecondTapOnThePinClosesItsPreviewAndAThirdOpensItAgain() {
        ActivityScenario.launch<MainActivity>(photoHikeBesideOtherTrailsIntent()).use { _ ->
            openPhotoHike()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PHOTO_PIN), JOURNEY_WAIT_MILLIS)

            tapPin()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PHOTO_PIN_PREVIEW), JOURNEY_WAIT_MILLIS)
            tapPin()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.PHOTO_PIN_PREVIEW), JOURNEY_WAIT_MILLIS)
            tapPin()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PHOTO_PIN_PREVIEW), JOURNEY_WAIT_MILLIS)
        }
    }

    /** TalkBack is not offered a pin or a preview the sheet or the screen's edge cuts off; the map stays. */
    @Test
    fun theMapOffersToClosePreviewsToScreenReadersOnlyWhileOneIsOpen() {
        ActivityScenario.launch<MainActivity>(photoHikeBesideOtherTrailsIntent()).use { _ ->
            openPhotoHike()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PHOTO_PIN), JOURNEY_WAIT_MILLIS)
            assertThat(mapActions().map { it.label }).doesNotContain(CLOSE_PHOTO)

            tapPin()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PHOTO_PIN_PREVIEW), JOURNEY_WAIT_MILLIS)
            val closePhoto = mapActions().filter { it.label == CLOSE_PHOTO }
            assertThat(closePhoto).hasSize(1)

            composeRule.runOnIdle { repeat(2) { closePhoto.single().action() } }
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.PHOTO_PIN_PREVIEW), JOURNEY_WAIT_MILLIS)
            assertThat(mapActions().map { it.label }).doesNotContain(CLOSE_PHOTO)
        }
    }

    private fun mapActions(): List<CustomAccessibilityAction> = composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_MAP)
        .fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()

    /** The pin's own click action, which is what TalkBack's double tap runs. */
    private fun tapPin() {
        composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_PIN).performSemanticsAction(SemanticsActions.OnClick)
    }

    /** The hike is the oldest of the four, below the fold of the half-height sheet. */
    private fun openPhotoHike() {
        composeRule.waitUntilAtLeastOneExists(hasText("Malerwinkel Loop"), timeoutMillis = JOURNEY_WAIT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST)
            .performScrollToNode(hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE))
        composeRule.onNodeWithText(TestFixtures.THUMSEE_LOOP_FAST_TITLE).performClick()
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN),
            timeoutMillis = JOURNEY_WAIT_MILLIS
        )
    }

    private fun photoHikeBesideOtherTrailsIntent(): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
            putExtra(LaunchConfigReader.EXTRA_SEED_NEARBY_TRAILS, "true")
            putExtra(LaunchConfigReader.EXTRA_SEED_PHOTO_COUNT, "1")
        }
    }

    private companion object {
        const val CLOSE_PHOTO = "Close photo"

        /** On the seeded Gotzenalm trail, kilometers from the hike whose photo is pinned. */
        val ON_GOTZENALM = GeoCoordinate(latitude = 47.581, longitude = 13.001)

        /** Near no trail at the zoom the journey taps at. */
        val BARE_MAP = GeoCoordinate(latitude = 47.600, longitude = 12.950)
    }
}
