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
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * A hike with no photos is given seeded Wikimedia Commons photos the first time it opens, credited,
 * and a photo the hiker deletes does not come back when the hike is opened again.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = HiltTestApplication::class, qualifiers = "w411dp-h891dp-port")
class HikeCommonsPhotosJourneyTest {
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
    fun firstOpenAddsCreditedCommonsPhotosOnceAndADeletedOneStaysDeleted() {
        ActivityScenario.launch<MainActivity>(hikeCommonsIntent()).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            openImportedHike()

            waitUntilCondition { renderer.lastTrailPhotosOverlay.value?.pins?.size == SEEDED_PHOTO_COUNT }
            val detail = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN)
            detail.performScrollToKey("photos")
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_COMMONS_ATTRIBUTION))
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_COMMONS_ATTRIBUTION).performScrollTo().assertIsDisplayed()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.HIKE_COMMONS_SEARCHING))
            val hikeId = requireNotNull(renderer.lastTrailPhotosOverlay.value?.pins?.first()?.pin?.photo?.hikeId)
            assertThat(runBlocking { hikeRepository.observeHike(hikeId).first()?.commonsPhotosAsked }).isTrue()

            val firstPhotoId = requireNotNull(renderer.lastTrailPhotosOverlay.value?.pins?.first()).pin.photo.id
            composeRule.onNodeWithTag(OpenHikesTestTags.hikePhotoTile(firstPhotoId)).performScrollTo().performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PHOTO_VIEWER))
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PHOTO_DELETE_BUTTON), 5_000L)
            composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DELETE_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PHOTO_DELETE_DIALOG))
            composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_DELETE_CONFIRM).performClick()
            waitUntilCondition { renderer.lastTrailPhotosOverlay.value?.pins?.size == SEEDED_PHOTO_COUNT - 1 }

            // Leave the hike and open it again: it was answered, so nothing is asked or added.
            composeRule.onNodeWithTag(OpenHikesTestTags.PHOTO_VIEWER_BACK).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_BACK))
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_BACK).performClick()
            openImportedHike()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_COMMONS_SEARCHING).assertDoesNotExist()
            waitUntilCondition { renderer.lastTrailPhotosOverlay.value?.pins?.size == SEEDED_PHOTO_COUNT - 1 }
            val photos = runBlocking { hikeRepository.observeHike(hikeId).first()?.photos.orEmpty() }
            assertThat(photos.map { it.id }).doesNotContain(firstPhotoId)
            assertThat(photos).hasSize(SEEDED_PHOTO_COUNT - 1)
        }
    }

    private fun openImportedHike() {
        composeRule.waitUntilAtLeastOneExists(hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE), timeoutMillis = 5_000L)
        composeRule.onNodeWithText(TestFixtures.THUMSEE_LOOP_FAST_TITLE).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), timeoutMillis = 5_000L)
    }

    private fun waitUntilCondition(condition: () -> Boolean) {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            condition()
        }
    }

    private fun hikeCommonsIntent(): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
            putExtra(LaunchConfigReader.EXTRA_HIKE_COMMONS, "true")
        }
    }

    private companion object {
        const val SEEDED_PHOTO_COUNT = 3
    }
}
