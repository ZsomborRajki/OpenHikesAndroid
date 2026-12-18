package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import app.openhikes.testing.isAtEnd
import app.openhikes.testing.scrollToEnd
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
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
            composeRule.waitUntilAtLeastOneExists(hasTestTag(OpenHikesTestTags.HIKE_LIST), JOURNEY_WAIT_MILLIS)
            val last = runBlocking { hikeRepository.hikes.first { it.size >= SEEDED_HIKES }.last() }
            composeRule.onNodeWithTag(OpenHikesTestTags.SHEET_DRAG_HANDLE).performClick()
            composeRule.waitForIdle()

            val list = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST)
            list.scrollToEnd()
            assertThat(list.isAtEnd()).isTrue()
            val row = composeRule.onNodeWithTag(OpenHikesTestTags.hikeRow(last.id.value))
            row.assertIsDisplayed()
            val offsetBefore = rowOffsetInList(last.id.value)
            row.performClick()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), JOURNEY_WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_BACK).performClick()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_LIST), JOURNEY_WAIT_MILLIS)
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(OpenHikesTestTags.hikeRow(last.id.value)).assertIsDisplayed()
            assertThat(rowOffsetInList(last.id.value)).isWithin(1f).of(offsetBefore)
            assertThat(composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST).isAtEnd()).isTrue()
        }
    }

    private fun rowOffsetInList(hikeId: String): Float {
        val listTop = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST).fetchSemanticsNode().positionInRoot.y
        val rowTop = composeRule.onNodeWithTag(OpenHikesTestTags.hikeRow(hikeId)).fetchSemanticsNode().positionInRoot.y
        return rowTop - listTop
    }

    private fun launchIntent(): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_SEED_HIKES, SEEDED_HIKES.toString())
        }
    }

    private companion object {
        /** More than a phone's expanded sheet shows, so the last one needs a scroll to the end. */
        const val SEEDED_HIKES = 12
    }
}
