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
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The map offers Record on the home screen only, where nothing else on screen begins a hike. */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class RecordButtonPlacementJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun aHikesDetailsOfferStartHikeWithoutRecordBesideIt() {
        assertRecordIsOnTheHomeMapAlone()
    }

    @Test
    @Config(qualifiers = "w800dp-h400dp-land")
    fun aHikesDetailsInTheSidePanelOfferStartHikeWithoutRecordBesideIt() {
        assertRecordIsOnTheHomeMapAlone()
    }

    private fun assertRecordIsOnTheHomeMapAlone() {
        ActivityScenario.launch<MainActivity>(launchIntent()).use {
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), JOURNEY_WAIT_MILLIS)
            composeRule.waitUntilAtLeastOneExists(
                hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE),
                JOURNEY_WAIT_MILLIS
            )

            composeRule.onNodeWithText(TestFixtures.THUMSEE_LOOP_FAST_TITLE).performClick()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.WALK_TOGGLE), JOURNEY_WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_TOGGLE).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MY_LOCATION_BUTTON).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.RECORD_BUTTON).assertDoesNotExist()

            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_BACK).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.RECORD_BUTTON), JOURNEY_WAIT_MILLIS)
        }
    }

    private fun launchIntent(): Intent =
        Intent(ApplicationProvider.getApplicationContext<Context>(), MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
        }
}
