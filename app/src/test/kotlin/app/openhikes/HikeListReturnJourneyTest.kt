package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.activity.BackEventCompat
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import app.openhikes.testing.isAtEnd
import app.openhikes.testing.scrollToEnd
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * My Hikes keeps its place across a hike opened from it: Back from the hike finds the list where
 * the hiker left it, at its very end as well, where the sheet growing under the opened hike could
 * pull the list back by the height of the search and chips it gave up.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class HikeListReturnJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var hikeRepository: HikeRepository

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun theLastHikeOpenedFromTheListComesBackWhereTheListWasLeft() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use {
            val last = openLastHike()
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_BACK).performClick()

            assertListCameBack(last)
        }
    }

    @Test
    fun aPredictiveBackFromTheLastHikeShowsAndLeavesTheListWhereItWasLeft() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use { scenario ->
            val last = openLastHike()

            scenario.onActivity { activity ->
                activity.onBackPressedDispatcher.dispatchOnBackStarted(backEvent(progress = 0f))
                activity.onBackPressedDispatcher.dispatchOnBackProgressed(backEvent(progress = 0.5f))
            }
            composeRule.waitForIdle()
            scenario.onActivity { activity -> activity.onBackPressedDispatcher.onBackPressed() }

            assertListCameBack(last)
        }
    }

    @Test
    fun theLastHikeComesBackWhereTheListWasLeftAfterOneOfItsPhotosWasOpenedFullWindow() {
        ActivityScenario.launch<MainActivity>(launchIntent(photoCount = 1)).use {
            val last = openLastHike(photoCount = 1)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).performScrollToKey("photos")
            composeRule.waitUntilAtLeastOneExists(hasTestTag(OpenHikesTestTags.HIKE_PHOTO_STRIP), JOURNEY_WAIT_MILLIS)
            val photo = runBlocking { hikeRepository.observeHike(last.hikeId).filterNotNull().first().photos.first() }
            composeRule.onNodeWithTag(OpenHikesTestTags.hikePhotoTile(photo.id)).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PHOTO_VIEWER), JOURNEY_WAIT_MILLIS)

            Espresso.pressBack()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.PHOTO_VIEWER), JOURNEY_WAIT_MILLIS)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), JOURNEY_WAIT_MILLIS)
            Espresso.pressBack()

            assertListCameBack(last)
        }
    }

    /**
     * Raises the sheet, scrolls My Hikes to its end and opens the last hike there, once the list
     * shows the whole library the launch asked for.
     */
    private fun openLastHike(photoCount: Int = 0): LastRow {
        val library = launchLibrary(photoCount)
        val last = library.last()
        // The list can trail the repository: an imported file is listed on its own before the
        // seeded hikes, written after it in one go, land above it and take the list back to its
        // top. The newest of them heading the list is the whole library on screen.
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.hikeRow(library.first().id.value)),
            JOURNEY_WAIT_MILLIS
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.SHEET_DRAG_HANDLE).performClick()
        composeRule.waitForIdle()

        val list = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST)
        list.scrollToEnd()
        composeRule.waitForIdle()
        assertThat(list.isAtEnd()).isTrue()
        val rowTag = OpenHikesTestTags.hikeRow(last.id.value)
        val row = composeRule.onNodeWithTag(rowTag)
        row.assertIsDisplayed()
        val offset = rowOffsetInList(rowTag)
        row.performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), JOURNEY_WAIT_MILLIS)
        return LastRow(last.id, rowTag, offset)
    }

    /**
     * The library the launch asked for, once all of it is written: the seeded hikes and, with
     * photos, the imported file, the library's oldest hike, holding them (they land after it).
     * Asked for with the main looper running, as the launch writes them from the main thread.
     */
    private fun launchLibrary(photoCount: Int): List<HikeSummary> {
        val hikeCount = if (photoCount > 0) SEEDED_HIKES + 1 else SEEDED_HIKES
        var library = emptyList<HikeSummary>()
        composeRule.waitUntilMainLooperShows {
            library = runBlocking { hikeRepository.hikes.first() }
            library.size == hikeCount && (photoCount == 0 || photoCountOf(library.last().id) == photoCount)
        }
        return library
    }

    private fun photoCountOf(hikeId: HikeId): Int? = runBlocking {
        hikeRepository.observeHike(hikeId).first()?.photos?.size
    }

    private fun assertListCameBack(last: LastRow) {
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_LIST), JOURNEY_WAIT_MILLIS)
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), JOURNEY_WAIT_MILLIS)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(last.tag).assertIsDisplayed()
        assertThat(rowOffsetInList(last.tag)).isWithin(1f).of(last.offsetInList)
        assertThat(composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST).isAtEnd()).isTrue()
    }

    private fun backEvent(progress: Float) = BackEventCompat(
        touchX = 0f,
        touchY = 0f,
        progress = progress,
        swipeEdge = BackEventCompat.EDGE_LEFT
    )

    private data class LastRow(val hikeId: HikeId, val tag: String, val offsetInList: Float)

    private fun rowOffsetInList(rowTag: String): Float {
        val listTop = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST).fetchSemanticsNode().positionInRoot.y
        val rowTop = composeRule.onNodeWithTag(rowTag).fetchSemanticsNode().positionInRoot.y
        return rowTop - listTop
    }

    private fun launchIntent(photoCount: Int = 0): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_SEED_HIKES, SEEDED_HIKES.toString())
            if (photoCount > 0) {
                // The imported file is the library's oldest hike, last in My Hikes, and the photos are its.
                putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
                putExtra(LaunchConfigReader.EXTRA_SEED_PHOTO_COUNT, photoCount.toString())
            }
        }
    }

    private companion object {
        /** More than a phone's expanded sheet shows, so the last one needs a scroll to the end. */
        const val SEEDED_HIKES = 12
    }
}
